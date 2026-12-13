package com.blindnav.assist.sensor

import kotlin.math.PI

/**
 * Bộ lọc thông thấp khử dao động nhịp bước (Gait Low-Pass Filter — TV3 Ngày 4 / Thứ 5).
 *
 * Cơ sở kỹ thuật:
 * - Nhịp bước đi bộ thông thường tạo dao động quanh 1.6 – 2.2 Hz.
 * - Dùng bộ lọc thông thấp bậc 1 theo thời gian thực (`dt` tính từ `elapsedRealtimeNanos`) với tần số cắt
 *   mặc định `cutoffHz = 1.5 Hz` (khớp cấu hình lọc bước chân 1.5 Hz trong `Kalman2D` của TV4):
 *   `alpha = dt / (rc + dt)`, trong đó `rc = 1 / (2 * pi * cutoffHz)`.
 * - Tính luôn trễ pha danh định (`nominalGroupDelayMs ≈ rc * 1000`) để phục vụ theo dõi ngân sách độ trễ.
 */
class GaitLowPassFilter(
    val cutoffHz: Double = DEFAULT_CUTOFF_HZ
) {
    init {
        require(cutoffHz > 0.0) { "cutoffHz phải > 0 (nhận: $cutoffHz)" }
    }

    private val rcSeconds: Double = 1.0 / (2.0 * PI * cutoffHz)

    private var initialized: Boolean = false
    private var filteredPitchDeg: Double = 0.0
    private var filteredRollDeg: Double = 0.0
    private var lastTimestampNs: Long = -1L

    /** Trễ nhóm ước lượng ở vùng tần số thấp (ms) của bộ lọc bậc 1: `tau = 1 / (2 * pi * fc)`. */
    val nominalDelayMs: Double
        get() = rcSeconds * 1000.0

    @Synchronized
    fun filter(raw: ChestOrientation, timestampNs: Long): ChestOrientation {
        if (!initialized) {
            filteredPitchDeg = raw.pitchDeg
            filteredRollDeg = raw.rollDeg
            lastTimestampNs = timestampNs
            initialized = true
            return raw
        }

        val dtSec = ((timestampNs - lastTimestampNs).coerceAtLeast(1_000_000L)) / 1_000_000_000.0
        lastTimestampNs = timestampNs

        // Bảo vệ nếu cảm biến tạm ngắt lâu (> 1 giây) để tránh bám giá trị cũ quá lâu.
        if (dtSec > MAX_GAP_SECONDS) {
            filteredPitchDeg = raw.pitchDeg
            filteredRollDeg = raw.rollDeg
            return raw
        }

        val alpha = (dtSec / (rcSeconds + dtSec)).coerceIn(0.0, 1.0)
        filteredPitchDeg += alpha * (raw.pitchDeg - filteredPitchDeg)
        filteredRollDeg += alpha * (raw.rollDeg - filteredRollDeg)

        return ChestOrientation(
            pitchDeg = filteredPitchDeg.coerceIn(-90.0, 90.0),
            rollDeg = filteredRollDeg.coerceIn(-180.0, 180.0)
        )
    }

    @Synchronized
    fun reset() {
        initialized = false
        filteredPitchDeg = 0.0
        filteredRollDeg = 0.0
        lastTimestampNs = -1L
    }

    companion object {
        const val DEFAULT_CUTOFF_HZ: Double = 1.5
        private const val MAX_GAP_SECONDS: Double = 1.0
    }
}
