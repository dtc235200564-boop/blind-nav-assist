package com.blindnav.assist.contract

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Kiểm thử đơn vị cho `contracts/` v1.1 (`FramePacket` tách `mode` + `environment`),
 * `SpatialObject`, `HazardAlert` và 4 kiểu staging phía Android.
 */
class Tv4ContractCompatibilityTest {

    @Test
    fun framePacketJson_matchesTv4SchemaV11RequiredFieldsAndEnvironment() {
        val packet = FramePacket(
            frameId = 42L,
            timestampNs = 583_920_114_000_000L,
            mode = ThermalMode.NORMAL,
            environment = EnvironmentMode.OUTDOOR,
            image = FrameImageMeta(480, 640, 90, FrameImageFormat.YUV_420_888),
            imu = FrameImuSample(pitchDeg = 10.2, rollDeg = -0.8, stepDetected = true, isPlaceholder = false),
            thermalStatus = "LIGHT"
        )

        val json = ContractJsonSerializer.toFramePacketJson(packet)
        assertTrue(json.contains("\"schema_version\":\"1.1\""))
        assertTrue(json.contains("\"frame_id\":42"))
        assertTrue(json.contains("\"timestamp_ns\":583920114000000"))
        assertTrue(json.contains("\"mode\":\"NORMAL\""))
        assertTrue(json.contains("\"environment\":\"OUTDOOR\""))
        assertTrue(json.contains("\"width\":480"))
        assertTrue(json.contains("\"height\":640"))
        assertTrue(json.contains("\"rotation_deg\":90"))
        assertTrue(json.contains("\"format\":\"YUV_420_888\""))
        assertTrue(json.contains("\"pitch_deg\":10.20"))
        assertTrue(json.contains("\"step_detected\":true"))
        assertTrue(json.contains("\"thermal_status\":\"LIGHT\""))
    }

    @Test
    fun spatialObjectPayload_andJson_matchTv4SchemaV1Keys() {
        val obj = DetectedObject(
            classId = 1,
            className = "motorbike",
            confidence = 0.87f,
            bbox = NormalizedBoundingBox(0.41f, 0.52f, 0.66f, 0.88f),
            trackId = 7
        )
        val depth = ObjectDepthEstimate(trackId = 7, className = "motorbike", dHorizMeters = 2.31f)

        val payload = Tv4ContractCompatibility.toSpatialObjectPayload(
            frameId = 1024L,
            detected = obj,
            depthEstimate = depth
        )

        assertEquals("1.0", payload["schema_version"])
        assertEquals(1024L, payload["frame_id"])
        assertEquals(7, payload["track_id"])
        assertEquals(1, payload["class_id"])
        assertEquals("motorbike", payload["class_name"])
        assertTrue(payload.containsKey("bbox"))
        assertTrue(payload.containsKey("depth"))

        val json = ContractJsonSerializer.toSpatialObjectJson(1024L, obj, depth)
        assertTrue(json.contains("\"schema_version\":\"1.0\""))
        assertTrue(json.contains("\"d_horiz_m\":2.310"))
    }

    @Test
    fun hazardAlertPayload_matchesTv4SchemaV1Enums() {
        val alert = Alert(
            alertId = 15L,
            frameId = 1024L,
            timestampNs = 583_920_131_000_000L,
            level = AlertLevel.CRITICAL,
            direction = AlertDirection.CENTER,
            audioClip = "STOP",
            hapticPattern = "CRITICAL",
            distanceMeters = 1.15f,
            faultReason = null,
            isMock = false
        )

        val payload = Tv4ContractCompatibility.toHazardAlertPayload(alert)
        assertEquals("1.0", payload["schema_version"])
        assertEquals("CRITICAL", payload["level"])
        assertEquals("STOP", payload["audio_clip"])
        assertTrue(payload["level"] in Tv4ContractCompatibility.TV4_ALERT_LEVELS)
        assertTrue(payload["audio_clip"] in Tv4ContractCompatibility.TV4_AUDIO_CLIPS)
        assertTrue(payload["haptic_pattern"] in Tv4ContractCompatibility.TV4_HAPTIC_PATTERNS)
    }

    @Test
    fun allStagingModesAndCoreMappingsAreAvailable() {
        assertEquals(setOf(Mode.NORMAL, Mode.MODERATE, Mode.SEVERE_PLAN_B2), Mode.entries.toSet())
        assertEquals(vn.blindnav.core.Environment.INDOOR, EnvironmentMode.INDOOR.toCoreEnvironment())
        assertEquals(vn.blindnav.core.Environment.OUTDOOR, EnvironmentMode.OUTDOOR.toCoreEnvironment())
    }
}
