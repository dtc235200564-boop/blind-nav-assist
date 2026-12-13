package com.blindnav.assist.camera

import com.blindnav.assist.time.MonotonicClock
import kotlin.math.abs

/** Nguồn gốc thực tế của mốc thời gian khung hình sau khi chuẩn hóa. */
enum class NormalizedTimestampSource(val label: String) {
    SENSOR_REALTIME("Camera Sensor REALTIME (elapsedRealtimeNanos)"),
    FALLBACK_SYSTEM_ELAPSED("SystemClock.elapsedRealtimeNanos() (fallback)")
}

/** Kết quả chuẩn hóa mốc thời gian của 1 khung hình CameraX. */
data class NormalizedFrameTimestamp(
    val timestampNs: Long,
    val source: NormalizedTimestampSource
)

/**
 * Chuẩn hóa timestamp của CameraX về duy nhất đồng hồ đơn điệu `SystemClock.elapsedRealtimeNanos()`.
 *
 * Vì sao cần lớp này:
 * - Một số thiết bị Android có `SENSOR_INFO_TIMESTAMP_SOURCE = UNKNOWN` (dùng uptimeMillis thay vì
 *   elapsedRealtimeNanos), làm lệch đồng hồ so với cảm biến IMU & Ring Buffer của TV4.
 * - Khi cảm biến camera dùng nguồn `REALTIME` và khớp miền với `elapsedRealtimeNanos()`, dùng trực tiếp
 *   `imageInfo.timestamp`. Ngược lại, tự động chuyển về `clock.elapsedRealtimeNanos()` và đảm bảo tăng đơn điệu.
 */
class CameraTimestampNormalizer(
    private val clock: MonotonicClock,
    private val maxAllowedDriftNs: Long = 2_000_000_000L // 2 giây
) {
    private var lastEmittedNs: Long = -1L

    @Synchronized
    fun normalize(
        sensorTimestampNs: Long,
        sensorTimestampSourceIsRealtime: Boolean
    ): NormalizedFrameTimestamp {
        val nowElapsedNs = clock.elapsedRealtimeNanos()
        val canUseSensorRealtime = sensorTimestampSourceIsRealtime &&
            sensorTimestampNs > 0L &&
            abs(sensorTimestampNs - nowElapsedNs) <= maxAllowedDriftNs

        val rawNs = if (canUseSensorRealtime) sensorTimestampNs else nowElapsedNs
        val source = if (canUseSensorRealtime) {
            NormalizedTimestampSource.SENSOR_REALTIME
        } else {
            NormalizedTimestampSource.FALLBACK_SYSTEM_ELAPSED
        }

        val monotonicNs = if (lastEmittedNs >= 0L && rawNs <= lastEmittedNs) {
            lastEmittedNs + 1L
        } else {
            rawNs
        }
        lastEmittedNs = monotonicNs

        return NormalizedFrameTimestamp(
            timestampNs = monotonicNs,
            source = source
        )
    }

    @Synchronized
    fun reset() {
        lastEmittedNs = -1L
    }
}
