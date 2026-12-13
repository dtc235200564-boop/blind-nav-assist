package com.blindnav.assist.mock

import com.blindnav.assist.contract.DepthResult
import com.blindnav.assist.mock.depth.MockDepthEstimator
import com.blindnav.assist.mock.depth.MockDepthProfile
import com.blindnav.assist.mock.detector.MockDetectionScenario
import com.blindnav.assist.mock.detector.MockObjectDetector
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Kiểm thử đơn vị cho [MockObjectDetector] và [MockDepthEstimator] (TV3 - Ngày 1).
 */
class MockDetectorAndDepthTest {

    @Test
    fun mockDetector_returnsAllowedCocoClasses_withValidMetadata() {
        val detector = MockObjectDetector(MockDetectionScenario.STREET_MIX)
        val frame = detector.detect(frameId = 5L, timestampNs = 123_456_789L)

        assertTrue(detector.isMock)
        assertTrue(frame.isMock)
        assertEquals(5L, frame.frameId)
        assertEquals(123_456_789L, frame.timestampNs)
        assertTrue(frame.objects.isNotEmpty())

        frame.objects.forEach { obj ->
            assertTrue(
                "Lớp '${obj.className}' phải thuộc 6 lớp cho phép Ngày 1",
                obj.className in MockObjectDetector.ALLOWED_MOCK_CLASSES
            )
            assertTrue(obj.confidence in 0f..1f)
            assertTrue(obj.trackId >= 0)
            assertTrue(obj.bbox.xMin in 0f..1f && obj.bbox.xMax in 0f..1f && obj.bbox.xMin < obj.bbox.xMax)
            assertTrue(obj.bbox.yMin in 0f..1f && obj.bbox.yMax in 0f..1f && obj.bbox.yMin < obj.bbox.yMax)
        }
    }

    @Test
    fun mockDetector_supportsSwitchingScenarios() {
        val detector = MockObjectDetector(MockDetectionScenario.STREET_MIX)
        val street = detector.detect(0L, 1000L)
        assertTrue(street.objects.any { it.className == "motorbike" })

        detector.setScenario(MockDetectionScenario.INDOOR_OBJECTS)
        val indoor = detector.detect(1L, 2000L)
        assertTrue(indoor.objects.any { it.className == "chair" })
        assertTrue(indoor.objects.any { it.className == "table" })

        detector.setScenario(MockDetectionScenario.EMPTY_SCENE)
        val empty = detector.detect(2L, 3000L)
        assertTrue(empty.objects.isEmpty())
    }

    @Test
    fun mockDepth_marksMockClearly_preservesFrameAndTimestamp_andChangesByProfile() {
        val detector = MockObjectDetector(MockDetectionScenario.STREET_MIX)
        val depthEstimator = MockDepthEstimator(MockDepthProfile.MEDIUM_RANGE)
        val detFrame = detector.detect(frameId = 10L, timestampNs = 999_000_000L)

        val mediumResult = depthEstimator.estimate(detFrame)
        assertTrue(depthEstimator.isMock)
        assertTrue(mediumResult.isMock)
        assertEquals(DepthResult.MOCK_SOURCE_LABEL, mediumResult.sourceLabel)
        assertEquals(detFrame.frameId, mediumResult.frameId)
        assertEquals(detFrame.timestampNs, mediumResult.timestampNs)
        assertEquals(detFrame.objects.size, mediumResult.objectDistances.size)
        assertFalse(mediumResult.dropOffDetected)
        mediumResult.objectDistances.forEach { est ->
            assertTrue("Khoảng cách mét phải > 0", est.dHorizMeters > 0f)
        }

        // Đổi cấu hình sang vật gần -> khoảng cách giả lập phải giảm rõ rệt
        depthEstimator.setProfile(MockDepthProfile.CLOSE_RANGE)
        val closeResult = depthEstimator.estimate(detFrame)
        assertNotEquals(
            mediumResult.objectDistances.first().dHorizMeters,
            closeResult.objectDistances.first().dHorizMeters
        )
        assertTrue(
            closeResult.objectDistances.first().dHorizMeters < mediumResult.objectDistances.first().dHorizMeters
        )

        // Đổi sang kịch bản bậc xuống -> cờ dropOffDetected bật
        depthEstimator.setProfile(MockDepthProfile.DROP_OFF_TEST)
        val dropOffResult = depthEstimator.estimate(detFrame)
        assertTrue(dropOffResult.dropOffDetected)
    }
}
