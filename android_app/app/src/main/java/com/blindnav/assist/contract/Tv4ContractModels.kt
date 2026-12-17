package com.blindnav.assist.contract

import vn.blindnav.core.Environment
import vn.blindnav.core.Mode as CoreMode
import java.util.Locale

/**
 * Các kiểu dữ liệu Kotlin đồng bộ 100% với `contracts/` v1.1 trong monorepo (TV3 - Final Sprint):
 * - `contracts/frame_packet.schema.json` v1.1: tách rõ `mode` (`NORMAL/MODERATE/SEVERE`) và
 *   `environment` (`INDOOR/OUTDOOR`).
 * - `contracts/spatial_object.schema.json` v1.0 & `contracts/hazard_alert.schema.json` v1.0.
 */

/** Môi trường di chuyển khớp `contracts/frame_packet.schema.json` v1.1 & `vn.blindnav.core.Environment`. */
enum class EnvironmentMode {
    INDOOR,
    OUTDOOR;

    fun toCoreEnvironment(): Environment = when (this) {
        INDOOR -> Environment.INDOOR
        OUTDOOR -> Environment.OUTDOOR
    }

    companion object {
        fun fromCore(env: Environment): EnvironmentMode = when (env) {
            Environment.INDOOR -> INDOOR
            Environment.OUTDOOR -> OUTDOOR
        }
    }
}

/** Chế độ tải/nhiệt khớp `contracts/frame_packet.schema.json` v1.1 & `vn.blindnav.core.Mode`. */
enum class ThermalMode(val coreMode: CoreMode) {
    NORMAL(CoreMode.NORMAL),
    MODERATE(CoreMode.MODERATE),
    SEVERE(CoreMode.SEVERE);

    companion object {
        fun fromCore(mode: CoreMode): ThermalMode = when (mode) {
            CoreMode.NORMAL -> NORMAL
            CoreMode.MODERATE -> MODERATE
            CoreMode.SEVERE -> SEVERE
        }
    }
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

/** Mẫu IMU đã qua Gait LPF đưa vào [FramePacket.imu]. */
data class FrameImuSample(
    val pitchDeg: Double = 0.0,
    val rollDeg: Double = 0.0,
    val stepDetected: Boolean = false,
    val isPlaceholder: Boolean = false
) {
    init {
        require(pitchDeg in -90.0..90.0) { "pitchDeg phải nằm trong [-90, 90]" }
        require(rollDeg in -180.0..180.0) { "rollDeg phải nằm trong [-180, 180]" }
    }
}

/**
 * Bản ghi FramePacket phía Android khớp 100% `contracts/frame_packet.schema.json` v1.1.
 */
data class FramePacket(
    val schemaVersion: String = FRAME_PACKET_SCHEMA_VERSION,
    val frameId: Long,
    val timestampNs: Long,
    val mode: ThermalMode = ThermalMode.NORMAL,
    val environment: EnvironmentMode = EnvironmentMode.OUTDOOR,
    val image: FrameImageMeta,
    val imu: FrameImuSample = FrameImuSample(),
    val thermalStatus: String? = null
) {
    init {
        require(schemaVersion == FRAME_PACKET_SCHEMA_VERSION) {
            "schemaVersion phải là $FRAME_PACKET_SCHEMA_VERSION"
        }
        require(frameId >= 0L) { "frameId phải >= 0" }
        require(timestampNs >= 0L) { "timestampNs phải >= 0" }
    }

    companion object {
        const val FRAME_PACKET_SCHEMA_VERSION: String = "1.1"
    }
}

/**
 * Bộ chuyển đổi JSON xuất chuỗi hợp lệ theo `contracts/frame_packet.schema.json` v1.1
 * và `contracts/spatial_object.schema.json` v1.0.
 */
object ContractJsonSerializer {

    /**
     * Xuất [FramePacket] sang JSON khớp 100% `contracts/frame_packet.schema.json` v1.1 (additionalProperties=false).
     */
    fun toFramePacketJson(packet: FramePacket): String {
        val devicePart = if (packet.thermalStatus != null) {
            ",\"device\":{\"thermal_status\":\"${packet.thermalStatus}\"}"
        } else {
            ""
        }
        return String.format(
            Locale.US,
            "{\"schema_version\":\"%s\",\"frame_id\":%d,\"timestamp_ns\":%d," +
                "\"mode\":\"%s\",\"environment\":\"%s\"," +
                "\"image\":{\"width\":%d,\"height\":%d,\"rotation_deg\":%d,\"format\":\"%s\"}," +
                "\"imu\":{\"pitch_deg\":%.2f,\"roll_deg\":%.2f,\"step_detected\":%s}%s}",
            packet.schemaVersion,
            packet.frameId,
            packet.timestampNs,
            packet.mode.name,
            packet.environment.name,
            packet.image.width,
            packet.image.height,
            packet.image.rotationDeg,
            packet.image.format.name,
            packet.imu.pitchDeg,
            packet.imu.rollDeg,
            packet.imu.stepDetected,
            devicePart
        )
    }

    /** Xuất một vật thể phát hiện + khoảng cách sang JSON khớp `contracts/spatial_object.schema.json` v1.0. */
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
