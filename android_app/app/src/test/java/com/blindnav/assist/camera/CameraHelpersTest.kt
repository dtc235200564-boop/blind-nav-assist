package com.blindnav.assist.camera

import com.blindnav.assist.time.MonotonicClock
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Kiểm thử đơn vị cho [CameraFpsTracker] và [CameraTimestampNormalizer] (TV3 - Ngày 2 / Thứ 3).
 */
class CameraHelpersTest {

    private class FixedClock(var nowNs: Long) : MonotonicClock {
        override fun elapsedRealtimeNanos(): Long = nowNs
    }

    @Test
    fun fpsTracker_computesAccurate30Fps_onUniformTimestamps() {
        val tracker = CameraFpsTracker(windowSize = 30)
        val stepNs = 33_333_333L // ~30.0 FPS
        var ts = 10_000_000_000L
        var fps = 0.0

        repeat(35) {
            fps = tracker.onFrame(ts)
            ts += stepNs
        }

        assertEquals(35L, tracker.totalFrames())
        assertEquals(0L, tracker.nonMonotonicTimestamps())
        assertTrue("FPS kỳ vọng ~30.0 nhưng nhận $fps", fps in 29.8..30.2)
    }

    @Test
    fun timestampNormalizer_usesSensorRealtime_whenInSync() {
        val clock = FixedClock(nowNs = 50_000_000_000L)
        val normalizer = CameraTimestampNormalizer(clock = clock)

        val res = normalizer.normalize(
            sensorTimestampNs = 49_995_000_000L, // lệch 5 ms so với elapsedRealtimeNanos
            sensorTimestampSourceIsRealtime = true
        )

        assertEquals(NormalizedTimestampSource.SENSOR_REALTIME, res.source)
        assertEquals(49_995_000_000L, res.timestampNs)
    }

    @Test
    fun timestampNormalizer_fallsBackToElapsedRealtime_whenUnknownOrDrifted_andGuaranteesMonotonic() {
        val clock = FixedClock(nowNs = 80_000_000_000L)
        val normalizer = CameraTimestampNormalizer(clock = clock)

        // Nguồn UNKNOWN (UPTIME) -> bắt buộc fallback về clock.elapsedRealtimeNanos()
        val first = normalizer.normalize(
            sensorTimestampNs = 12_000_000_000L,
            sensorTimestampSourceIsRealtime = false
        )
        assertEquals(NormalizedTimestampSource.FALLBACK_SYSTEM_ELAPSED, first.source)
        assertEquals(80_000_000_000L, first.timestampNs)

        // Nếu nhận cùng mốc thời gian, normalizer vẫn phải đảm bảo tăng đơn điệu (+1 ns)
        val second = normalizer.normalize(
            sensorTimestampNs = 12_000_000_000L,
            sensorTimestampSourceIsRealtime = false
        )
        assertTrue(second.timestampNs > first.timestampNs)
    }
}
