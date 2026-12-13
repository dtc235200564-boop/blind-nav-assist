package com.blindnav.assist.pipeline

import com.blindnav.assist.contract.EnvironmentMode
import com.blindnav.assist.contract.FrameImageFormat
import com.blindnav.assist.contract.FrameImageMeta
import com.blindnav.assist.contract.Mode
import com.blindnav.assist.mock.depth.MockDepthEstimator
import com.blindnav.assist.mock.detector.MockObjectDetector
import com.blindnav.assist.time.MonotonicClock
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Kiểm thử đơn vị cho [MockPipelineCoordinator]:
 * xác minh cả luồng offline (`stepFrame`) và luồng CameraX (`processCameraFrame`),
 * đảm bảo nhất quán `frameId`, `timestampNs` (monotonic), nối `FramePacket` v1.0 và ghi log từng bước.
 */
class MockPipelineCoordinatorTest {

    private class FakeMonotonicClock(private var currentNs: Long) : MonotonicClock {
        override fun elapsedRealtimeNanos(): Long {
            val value = currentNs
            currentNs += 500_000L // +0.5 ms mỗi lần đọc mốc bước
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

        assertEquals(first.framePacket.frameId, first.detectionFrame.frameId)
        assertEquals(first.framePacket.timestampNs, first.detectionFrame.timestampNs)
        assertEquals(first.detectionFrame.frameId, first.depthResult.frameId)
        assertEquals(first.detectionFrame.timestampNs, first.depthResult.timestampNs)

        assertTrue(second.detectionFrame.timestampNs > first.detectionFrame.timestampNs)

        // Kiểm tra thứ tự mốc thời gian từng bước trong cùng 1 frame
        val ts = first.stepTimestampsNs
        assertTrue(ts.tFrameCapturedNs <= ts.tContractBuiltNs)
        assertTrue(ts.tContractBuiltNs <= ts.tDetectionDoneNs)
        assertTrue(ts.tDetectionDoneNs <= ts.tDepthDoneNs)
        assertTrue(ts.tDepthDoneNs <= ts.tPipelineDoneNs)

        assertNull(first.pendingAlert)
        assertEquals(Mode.NORMAL, first.mode)

        // Xác minh đã ghi log từng bước với FramePacket JSON
        assertTrue(logger.entries.any { it.contains("[E2E_STEPS]") && it.contains("frameId=0") && it.contains("\"schema_version\":\"1.0\"") })
        assertTrue(logger.entries.any { it.contains("[E2E_STEPS]") && it.contains("frameId=1") })
    }

    @Test
    fun processCameraFrame_buildsValidContractPacket_andPreservesCameraTimestamp() {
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

        val cameraMeta = FrameImageMeta(
            width = 480,
            height = 640,
            rotationDeg = 90,
            format = FrameImageFormat.YUV_420_888
        )
        val snap = coordinator.processCameraFrame(
            imageMeta = cameraMeta,
            capturedTimestampNs = 4_999_000_000L
        )

        assertEquals(FrameSourceType.CAMERAX_LIVE, snap.sourceType)
        assertEquals(PipelineRunState.RUNNING_CAMERAX, snap.runState)
        assertEquals(EnvironmentMode.INDOOR, snap.framePacket.mode)
        assertEquals(4_999_000_000L, snap.framePacket.timestampNs)
        assertEquals(4_999_000_000L, snap.detectionFrame.timestampNs)
        assertEquals(4_999_000_000L, snap.depthResult.timestampNs)
        assertEquals(480, snap.framePacket.image.width)
        assertEquals(640, snap.framePacket.image.height)
        assertTrue(snap.frameAndTimestampSynced)
        assertTrue(logger.entries.any { it.contains("src=CAMERAX_LIVE") && it.contains("\"mode\":\"INDOOR\"") })
    }
}
