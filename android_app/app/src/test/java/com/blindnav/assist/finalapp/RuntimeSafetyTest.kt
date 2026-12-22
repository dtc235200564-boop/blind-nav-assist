package com.blindnav.assist.finalapp

import com.blindnav.assist.feedback.AlertClipSelector
import com.blindnav.assist.feedback.SoundClipKey
import com.blindnav.assist.ml.*
import com.blindnav.assist.sensor.ImuTelemetry
import com.blindnav.assist.service.AppPipelineSession
import com.blindnav.assist.service.NearVehicle
import org.junit.Assert.*
import org.junit.Test
import org.tensorflow.lite.DataType
import vn.blindnav.core.*
import java.util.concurrent.CountDownLatch
import kotlin.concurrent.thread

class RuntimeSafetyTest {
    private val calibration = CalibrationConfig.SAMPLE

    private fun valid(map: FloatArray) =
        validDepth(map, 4, 4, calibration, Environment.INDOOR, 10.0)

    @Test fun invalidMapsDoNotRefreshDepth() {
        for (value in listOf(0f, -1f, Float.NaN, Float.POSITIVE_INFINITY)) {
            assertFalse(valid(FloatArray(16) { value }))
        }
        val map = FloatArray(16)
        for (i in listOf(5, 7, 13)) map[i] = 1f
        assertFalse(valid(map))
        map[15] = 1f
        assertTrue(valid(map))
        assertFalse(valid(FloatArray(16) { if (it % 2 == 0) 1f else 0f }))
        assertFalse(valid(FloatArray(16) { 100f }))
    }

    @Test fun staleImuUsesSampleTime() {
        assertTrue(ImuTelemetry().isStale(1))
        val sample = ImuTelemetry(active = true, sampleCount = 1, lastTimestampNs = 10)
        assertFalse(sample.isStale(1_000_000_010L))
        assertTrue(sample.isStale(1_000_000_011L))
    }

    @Test fun bothTensorTypesMustBeFloat32() {
        requireFloat32(DataType.FLOAT32, DataType.FLOAT32)
        assertThrows(IllegalArgumentException::class.java) { requireFloat32(DataType.INT8, DataType.FLOAT32) }
        assertThrows(IllegalArgumentException::class.java) { requireFloat32(DataType.FLOAT32, DataType.UINT8) }
    }

    @Test fun missingCheckpointNeverUsesOtherEnvironment() {
        assertNull(checkpoint(Environment.INDOOR, null, "out"))
        assertNull(checkpoint(Environment.OUTDOOR, "in", null))
        assertEquals("in", checkpoint(Environment.INDOOR, "in", null))
        assertTrue(needsImageNet("DAV2_indoor.tflite"))
        assertTrue(needsImageNet("depth_anything_v2.tflite"))
        assertFalse(needsImageNet("dav2_builtin_norm.tflite"))
        assertFalse(needsImageNet("depth_anything_raw01.tflite"))
        assertFalse(needsImageNet("yolo26n_depth_384.tflite"))
    }

    @Test fun imageNetChannelsAreNormalizedAfterScaling() {
        val frame = YuvFrameSnapshot(1, 1, 2, 2, 0, ByteArray(4), 2,
            byteArrayOf(-128), byteArrayOf(-128), 1, 1)
        for (layout in YoloInputLayout.entries) {
            val spec = YoloInputSpec(layout, 1, 1)
            val buffer = YoloInputPreprocessor.allocateInputBuffer(spec)
            YuvFrameConverter.fillModelInputBuffer(frame, spec, buffer, true)
            assertEquals(-0.485f / 0.229f, buffer.float, 0.0001f)
            assertEquals(-0.456f / 0.224f, buffer.float, 0.0001f)
            assertEquals(-0.406f / 0.225f, buffer.float, 0.0001f)
        }
    }

    @Test fun parallelUpdatesPreserveEveryIncrement() {
        val session = AppPipelineSession
        val previous = session.runtimeStatus
        val fgs = session.fgsStatus
        try {
            val start = CountDownLatch(1)
            val writers = List(4) {
                thread {
                    start.await()
                    repeat(500) {
                        session.updateRuntimeStatus { it.copy(csvRowCount = it.csvRowCount + 1) }
                        session.updateFgsStatus { it.copy(totalFgsFrames = it.totalFgsFrames + 1) }
                    }
                }
            }
            start.countDown()
            writers.forEach { it.join() }
            assertEquals(previous.csvRowCount + 2000, session.runtimeStatus.csvRowCount)
            assertEquals(fgs.totalFgsFrames + 2000, session.fgsStatus.totalFgsFrames)
        } finally {
            session.updateRuntimeStatus { previous }
            session.updateFgsStatus { fgs }
        }
    }

    private val bike = RawDetection(1, 0.4f, 0.4f, 0f, 0.6f, 0.35f)
    private val car = bike.copy(classId = 2, yMax = 0.5f)

    private fun warning(box: RawDetection, pitch: Double? = null) =
        NearVehicle().evaluate(listOf(box), 1, 1, calibration.intrinsics, 1.25, pitch)

    @Test fun vehicleLevelsClipsAndFaultPriority() {
        val high = warning(bike)!!
        val critical = warning(car)!!
        assertEquals(AlertLevel.HIGH, high.alert.level)
        assertEquals(HapticPattern.HIGH, high.alert.hapticPattern)
        assertEquals(HapticPattern.CRITICAL, critical.alert.hapticPattern)
        assertEquals(SoundClipKey.MOTORBIKE, AlertClipSelector.selectClip(high.alert, high.classId))
        assertEquals(SoundClipKey.STOP, AlertClipSelector.selectClip(critical.alert, critical.classId))
        assertEquals(SoundClipKey.CAR, AlertClipSelector.selectClip(high.alert, 2))
        val fault = critical.alert.copy(level = AlertLevel.FAIL_SAFE, faultReason = "STALE")
        assertEquals(SoundClipKey.STOP, AlertClipSelector.selectClip(fault, 2))
    }

    @Test fun groundPlaneAreaAndConfidence() {
        assertNull(warning(car.copy(confidence = 0.39f)))
        assertNull(warning(car.copy(classId = 0)))
        val small = bike.copy(yMin = 0.8f, yMax = 1f)
        assertNull(warning(small))
        assertEquals(AlertLevel.HIGH, warning(small, 10.0)!!.alert.level)
        assertEquals(AlertLevel.CRITICAL, warning(small, 25.0)!!.alert.level)
        assertEquals(AlertLevel.HIGH, warning(small.copy(xMin = 0f, xMax = 0.8f))!!.alert.level)
    }

    @Test fun mostUrgentVehicleWinsAndCooldownIsShared() {
        val gate = NearVehicle()
        fun runAt(time: Long) = gate.evaluate(listOf(bike, car), 5, time, calibration.intrinsics, 1.25, null)
        assertEquals(2, runAt(0)!!.classId)
        assertNull(runAt(1_499_999_999))
        assertNotNull(runAt(1_500_000_000))
    }
}
