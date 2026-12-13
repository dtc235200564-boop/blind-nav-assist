package com.blindnav.assist.pipeline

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
 * xác minh tính nhất quán của `frameId`, `timestampNs` (monotonic) và cơ chế ghi log.
 */
class MockPipelineCoordinatorTest {

    private class FakeMonotonicClock(private var currentNs: Long) : MonotonicClock {
        override fun elapsedRealtimeNanos(): Long {
            val value = currentNs
            currentNs += 33_333_333L // ~30 FPS step giả lập cho unit test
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
    fun stepFrame_incrementsFrameIdMonotonically_andSyncsDetectorWithDepth() {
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

        assertTrue(first.frameAndTimestampSynced)
        assertTrue(second.frameAndTimestampSynced)
        assertEquals(first.detectionFrame.frameId, first.depthResult.frameId)
        assertEquals(first.detectionFrame.timestampNs, first.depthResult.timestampNs)
        assertEquals(second.detectionFrame.frameId, second.depthResult.frameId)
        assertEquals(second.detectionFrame.timestampNs, second.depthResult.timestampNs)

        assertTrue(
            "Timestamp phải tăng đơn điệu giữa các khung hình",
            second.detectionFrame.timestampNs > first.detectionFrame.timestampNs
        )

        // Ngày 1 không tự sinh Alert (thuộc Core Engine TV4)
        assertNull(first.pendingAlert)
        assertEquals(Mode.NORMAL, first.mode)

        // Xác minh đã ghi log kết quả khung hình giả lập
        assertTrue(logger.entries.any { it.contains("[MOCK_FRAME]") && it.contains("frameId=0") })
        assertTrue(logger.entries.any { it.contains("[MOCK_FRAME]") && it.contains("frameId=1") })
    }
}
