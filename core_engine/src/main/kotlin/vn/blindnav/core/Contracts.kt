package vn.blindnav.core

// Bản Kotlin của contracts/spatial_object.schema.json và contracts/hazard_alert.schema.json (v1.0).
// Tên enum trùng đúng chuỗi trong schema để TV3 ghi log / so sánh trực tiếp.

enum class AlertLevel(val rank: Int) { HIGH(1), CRITICAL(2), FAIL_SAFE(3) }

enum class HazardType { H1_STATIC_OBSTACLE, H2_DROP_OFF, H3_HEAD_LEVEL, H4_MOVING_CROSSING, SYSTEM_FAULT }

/** Vật nguy hiểm nằm ở đâu so với hướng đi. */
enum class Direction { LEFT, CENTER, RIGHT, NONE }

/** Clip SoundPool một từ ≤ 300 ms: STOP = "Dừng!", LEFT = "Trái!", RIGHT = "Phải!". */
enum class AudioClip { STOP, LEFT, RIGHT, NONE }

/** Mẫu rung: HIGH 1 nhịp, CRITICAL 3 nhịp, FAIL_SAFE rung dài 400 ms. */
enum class HapticPattern { HIGH, CRITICAL, FAIL_SAFE, NONE }

data class DepthInfo(val dRawM: Double?, val dHorizM: Double, val source: DepthSource)

/** Trạng thái Kalman2D [u, u_dot, d, d_dot] + TTC. */
data class Motion(val u: Double, val uDot: Double, val d: Double, val dDot: Double, val ttcS: Double?)

data class SpatialObject(
    val frameId: Long,
    val trackId: Int?,
    val classId: Int,
    val className: String,
    val confidence: Float,
    val bbox: BBox,
    val depth: DepthInfo? = null,
    val bearingDeg: Double? = null,
    val motion: Motion? = null,
) {
    /** Khoảng cách tốt nhất hiện có: Kalman nếu đã có, không thì lần đo Depth gần nhất. */
    val distanceM: Double? get() = motion?.d ?: depth?.dHorizM

    fun toJson(): String {
        val b = bbox.clamped()
        val parts = mutableListOf(
            "\"schema_version\":\"1.0\"",
            "\"frame_id\":$frameId",
            "\"track_id\":${trackId ?: "null"}",
            "\"class_id\":$classId",
            "\"class_name\":${jsonString(className)}",
            "\"confidence\":${jsonNumber(confidence.toDouble().coerceIn(0.0, 1.0))}",
            "\"bbox\":{\"x_min\":${jsonNumber(b.xMin.toDouble())},\"y_min\":${jsonNumber(b.yMin.toDouble())},\"x_max\":${jsonNumber(b.xMax.toDouble())},\"y_max\":${jsonNumber(b.yMax.toDouble())}}",
        )
        depth?.let {
            val raw = it.dRawM?.let { r -> "\"d_raw_m\":${jsonNumber(r.coerceAtLeast(0.0))}," } ?: ""
            parts += "\"depth\":{$raw\"d_horiz_m\":${jsonNumber(it.dHorizM.coerceAtLeast(0.0))},\"source\":\"${it.source.name}\"}"
        }
        bearingDeg?.let { parts += "\"bearing_deg\":${jsonNumber(it.coerceIn(-90.0, 90.0))}" }
        motion?.let {
            parts += "\"motion\":{\"u\":${jsonNumber(it.u)},\"u_dot\":${jsonNumber(it.uDot)},\"d\":${jsonNumber(it.d.coerceAtLeast(0.0))}," +
                "\"d_dot\":${jsonNumber(it.dDot)},\"ttc_s\":${jsonNumber(it.ttcS?.coerceAtLeast(0.0))}}"
        }
        return parts.joinToString(",", "{", "}")
    }
}

data class HazardAlert(
    val alertId: Long,
    val timestampNs: Long,
    val frameId: Long?,
    val level: AlertLevel,
    val hazardType: HazardType,
    val direction: Direction,
    val audioClip: AudioClip,
    val hapticPattern: HapticPattern,
    val ttcS: Double? = null,
    val distanceM: Double? = null,
    val sourceTrackId: Int? = null,
    /** Bắt buộc khi level = FAIL_SAFE: STALE / STALL / QUALITY_REJECT / THERMAL. */
    val faultReason: String? = null,
) {
    init {
        require(level != AlertLevel.FAIL_SAFE || faultReason != null) { "FAIL_SAFE phải có fault_reason" }
        require(faultReason == null || faultReason in FAULT_REASONS) { "fault_reason không hợp lệ: $faultReason" }
    }

    fun toJson(): String = listOf(
        "\"schema_version\":\"1.0\"",
        "\"alert_id\":$alertId",
        "\"timestamp_ns\":$timestampNs",
        "\"frame_id\":${frameId ?: "null"}",
        "\"level\":\"${level.name}\"",
        "\"hazard_type\":\"${hazardType.name}\"",
        "\"direction\":\"${direction.name}\"",
        "\"audio_clip\":\"${audioClip.name}\"",
        "\"haptic_pattern\":\"${hapticPattern.name}\"",
        "\"ttc_s\":${jsonNumber(ttcS?.coerceAtLeast(0.0))}",
        "\"distance_m\":${jsonNumber(distanceM?.coerceAtLeast(0.0))}",
        "\"source_track_id\":${sourceTrackId ?: "null"}",
        "\"fault_reason\":${faultReason?.let { jsonString(it) } ?: "null"}",
    ).joinToString(",", "{", "}")

    companion object {
        val FAULT_REASONS = setOf("STALE", "STALL", "QUALITY_REJECT", "THERMAL")
    }
}
