package com.blindnav.assist.finalapp

import com.blindnav.assist.feedback.AlertClipSelector
import com.blindnav.assist.feedback.HapticPatterns
import com.blindnav.assist.feedback.SoundClipKey
import com.blindnav.assist.ml.DepthLiteRtEstimator
import com.blindnav.assist.ml.FpsBudgetController
import com.blindnav.assist.ml.TeamConfigLoader
import com.blindnav.assist.ml.YoloPostProcessor
import com.blindnav.assist.sensor.AccelerometerStepFallback
import com.blindnav.assist.sensor.VolumeKeyModeToggle
import com.blindnav.assist.telemetry.TelemetryCsvFormatter
import com.blindnav.assist.telemetry.TelemetryCsvRow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import vn.blindnav.core.AlertLevel
import vn.blindnav.core.AudioClip
import vn.blindnav.core.BlindNavCoreEngine
import vn.blindnav.core.CalibrationConfig
import vn.blindnav.core.Direction
import vn.blindnav.core.Environment
import vn.blindnav.core.HapticPattern
import vn.blindnav.core.HazardAlert
import vn.blindnav.core.HazardType
import vn.blindnav.core.Mode
import vn.blindnav.core.WatchdogState

/**
 * Kiểm thử đơn vị cho toàn bộ module mới của Final Sprint (TV3) và tích hợp trực tiếp `:core_engine` (TV4).
 */
class FinalSprintModulesTest {

    @Test
    fun yoloPostProcessor_decodesVn12Output1x16xN_withClassRegistry() {
        val registry = TeamConfigLoader.defaultVn12Registry()
        val channels = 16 // 4 bbox + 12 VN-12 classes
        val numBoxes = 2
        val out = FloatArray(channels * numBoxes)

        // Box 0: pothole (class_id = 5)
        out[0 * numBoxes + 0] = 256f
        out[1 * numBoxes + 0] = 400f
        out[2 * numBoxes + 0] = 120f
        out[3 * numBoxes + 0] = 60f
        out[(4 + 5) * numBoxes + 0] = 0.88f

        // Box 1: stairs_down (class_id = 7)
        out[0 * numBoxes + 1] = 256f
        out[1 * numBoxes + 1] = 350f
        out[2 * numBoxes + 1] = 200f
        out[3 * numBoxes + 1] = 100f
        out[(4 + 7) * numBoxes + 1] = 0.79f

        val dets = YoloPostProcessor.decodeAndNms(
            flatOutput = out,
            outputShape = intArrayOf(1, channels, numBoxes),
            inputWidth = 512,
            inputHeight = 512,
            vn12Registry = registry
        )

        assertEquals(2, dets.size)
        assertEquals(5, dets[0].classId)
        assertEquals("pothole", dets[0].className)
        assertEquals(7, dets[1].classId)
        assertEquals("stairs_down", dets[1].className)
    }

    @Test
    fun depthOutputShapeParser_andFpsBudget_followSpec() {
        assertEquals(384 to 384, DepthLiteRtEstimator.parseDepthOutputHw(intArrayOf(1, 1, 384, 384)))
        assertEquals(308 to 308, DepthLiteRtEstimator.parseDepthOutputHw(intArrayOf(1, 308, 308)))
        assertEquals(384 to 384, DepthLiteRtEstimator.parseDepthOutputHw(intArrayOf(1, 384, 384, 1)))

        val normal = FpsBudgetController.budgetFor(Mode.NORMAL)
        val moderate = FpsBudgetController.budgetFor(Mode.MODERATE)
        val severe = FpsBudgetController.budgetFor(Mode.SEVERE)
        assertTrue(normal.yoloMinIntervalNs < moderate.yoloMinIntervalNs)
        assertTrue(moderate.yoloMinIntervalNs < severe.yoloMinIntervalNs)
        assertTrue(normal.depthMinIntervalNs < moderate.depthMinIntervalNs)
        assertTrue(moderate.depthMinIntervalNs < severe.depthMinIntervalNs)
    }

    @Test
    fun volumeKeyToggle_triggersExactlyOnceAfter1000ms() {
        val toggle = VolumeKeyModeToggle(holdDurationMs = 1000L)
        assertFalse(toggle.onVolumeDownPressed(1000L))
        assertFalse(toggle.onVolumeDownPressed(1500L))
        assertTrue(toggle.onVolumeDownPressed(2000L))
        assertFalse(toggle.onVolumeDownPressed(2500L)) // Không bắn lặp khi vẫn đang giữ
        toggle.onVolumeDownReleased()
        assertFalse(toggle.onVolumeDownPressed(3000L))
        assertTrue(toggle.onVolumeDownPressed(4050L))
    }

    @Test
    fun accelerometerStepFallback_detectsWalkingPeak() {
        val fallback = AccelerometerStepFallback()
        var ts = 1_000_000_000L
        assertFalse(fallback.onAcceleration(0.0, 9.81, 0.0, ts))
        ts += 400_000_000L
        assertTrue(fallback.onAcceleration(0.0, 13.5, 0.0, ts)) // Đỉnh bước chân > 1.18g
        ts += 100_000_000L
        assertFalse(fallback.onAcceleration(0.0, 13.5, 0.0, ts)) // Chống bắn đúp trong 350ms
    }

    @Test
    fun audioClipSelector_hapticPatterns_andCsv15Columns_areExact() {
        val failSafe = HazardAlert(
            alertId = 1L,
            timestampNs = 583_920_114_000_000L,
            frameId = null,
            level = AlertLevel.FAIL_SAFE,
            hazardType = HazardType.SYSTEM_FAULT,
            direction = Direction.NONE,
            audioClip = AudioClip.NONE,
            hapticPattern = HapticPattern.FAIL_SAFE,
            faultReason = "QUALITY_REJECT"
        )
        assertEquals(SoundClipKey.STOP, AlertClipSelector.selectClip(failSafe))
        assertEquals(400L, HapticPatterns.FAIL_SAFE_DURATION_MS)
        assertEquals(6, HapticPatterns.CRITICAL_TIMINGS_MS.size) // 3 nhịp rung

        val headerCols = TelemetryCsvFormatter.HEADER.split(",")
        assertEquals(15, headerCols.size)

        val row = TelemetryCsvRow(
            timestampNs = 583_920_114_000_000L,
            frameId = 1024L,
            mode = Mode.NORMAL,
            environment = Environment.OUTDOOR,
            yoloFps = 18.4,
            depthFps = 6.2,
            yoloMs = 34.1,
            depthMs = 98.5,
            batteryTempC = 36.2f,
            thermalStatus = "NONE",
            watchdogState = WatchdogState.NORMAL,
            alertLevel = "CRITICAL",
            hazardType = "H1_STATIC_OBSTACLE",
            direction = "LEFT",
            dHorizM = 1.15
        )
        val csvLine = TelemetryCsvFormatter.formatRow(row)
        assertEquals(15, csvLine.split(",").size)
        assertEquals(
            "583920114000000,1024,NORMAL,OUTDOOR,18.4,6.2,34.1,98.5,36.2,NONE,NORMAL,CRITICAL,H1_STATIC_OBSTACLE,LEFT,1.15",
            csvLine
        )
    }

    @Test
    fun blindNavCoreEngine_integration_emitsFailSafeWhenLensCovered() {
        val engine = BlindNavCoreEngine(
            calibration = CalibrationConfig.SAMPLE,
            classRegistry = TeamConfigLoader.defaultVn12Registry(),
            hCamM = 1.25f,
            lStepM = 0.70f
        )

        // Gửi khung đen hoàn toàn (che ống kính) liên tục trong 1.2 giây -> Watchdog phải phát FAIL_SAFE
        val darkFrame = ByteArray(64 * 48) { 0 }
        var ts = 1_000_000_000L
        var failSafeAlert: HazardAlert? = null
        for (i in 0L..15L) {
            val q = engine.onCameraFrame(i, ts, darkFrame, 64, 48, 10f, 0f)
            assertFalse(q.passed)
            val a = engine.onWatchdogTick(ts)
            if (a != null && a.level == AlertLevel.FAIL_SAFE) {
                failSafeAlert = a
                break
            }
            ts += 100_000_000L
        }

        assertNotNull("Khi che ống kính liên tục > 1s, BlindNavCoreEngine phải phát FAIL_SAFE", failSafeAlert)
        assertEquals(HapticPattern.FAIL_SAFE, failSafeAlert!!.hapticPattern)
    }
}
