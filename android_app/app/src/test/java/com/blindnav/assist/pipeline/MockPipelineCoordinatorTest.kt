package com.blindnav.assist.pipeline

import com.blindnav.assist.contract.EnvironmentMode
import com.blindnav.assist.contract.FrameImageFormat
import com.blindnav.assist.contract.FrameImageMeta
import com.blindnav.assist.contract.Mode
import com.blindnav.assist.contract.ThermalMode
import com.blindnav.assist.mock.depth.MockDepthEstimator
import com.blindnav.assist.mock.detector.MockObjectDetector
import com.blindnav.assist.time.MonotonicClock
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Kiểm thử đơn vị cho [MockPipelineCoordinator] với `contracts v1.1` (`mode` + `environment`).
 */
class MockPipelineCoordinatorTest {

    private class FakeMonotonicClock(private var currentNs: Long) : MonotonicClock {
        override fun elapsedRealtimeNanos(): Long {
            val value = currentNs
            currentNs += 500_000L
            return value
        }
    }

    private class CapturingLogger : PipelineLogger {
        val entries = mutableListOf<String>()
        override fun d(tag: String, message: String) {
            entries.add("$tag: $message")
        }
    }

    @Test
    fun stepFrame_incrementsFrameIdMonotonically_andSyncsContractDetectorAndDepth() {
        val clock = FakeMonotonicClock(currentNs = 1_000_000_000L)
        val logger = CapturingLogger()
        val coordinator = MockPipelineCoordinator(
            clock = clock,
            detector = MockObjectDetector(),
            depthEstimator = MockDepthEstimator(),
            logger = logger
        )

        coordinator.start()
        val first = coordinator.stepFrame()
        val second = coordinator.stepFrame()

        assertEquals(0L, first.detectionFrame.frameId)
        assertEquals(1L, second.detectionFrame.frameId)
        assertEquals(FrameSourceType.MOCK_OFFLINE, first.sourceType)
        assertTrue(first.frameAndTimestampSynced)
        assertTrue(second.frameAndTimestampSynced)
        assertTrue(first.timestampMonotonic)
        assertTrue(second.timestampMonotonic)
        assertEquals(ThermalMode.NORMAL, first.framePacket.mode)
        assertEquals(EnvironmentMode.OUTDOOR, first.framePacket.environment)
        assertNull(first.pendingAlert)
        assertEquals(Mode.NORMAL, first.mode)

        assertTrue(logger.entries.any { it.contains("[E2E_STEPS]") && it.contains("\"schema_version\":\"1.1\"") })
    }

    @Test
    fun processCameraFrame_buildsValidContractV11Packet_andPreservesCameraTimestamp() {
        val clock = FakeMonotonicClock(currentNs = 5_000_000_000L)
        val logger = CapturingLogger()
        val coordinator = MockPipelineCoordinator(
            clock = clock,
            detector = MockObjectDetector(),
            depthEstimator = MockDepthEstimator(),
            logger = logger,
            cameraLogStride = 1
        )

        coordinator.setEnvironmentMode(EnvironmentMode.INDOOR)
        coordinator.startCameraXMode()

        val cameraMeta = FrameImageMeta(480, 640, 90, FrameImageFormat.YUV_420_888)
        val snap = coordinator.processCameraFrame(cameraMeta, capturedTimestampNs = 4_999_000_000L)

        assertEquals(FrameSourceType.CAMERAX_LIVE, snap.sourceType)
        assertEquals(EnvironmentMode.INDOOR, snap.framePacket.environment)
        assertEquals(ThermalMode.NORMAL, snap.framePacket.mode)
        assertEquals(4_999_000_000L, snap.framePacket.timestampNs)
        assertTrue(snap.frameAndTimestampSynced)
        assertTrue(logger.entries.any { it.contains("src=CAMERAX_LIVE") && it.contains("\"environment\":\"INDOOR\"") })
    }
}
