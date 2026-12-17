package vn.blindnav.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class ContractsTest {
    @Test
    fun `doc dung 12 lop tu classes yaml cua TV1`() {
        val r = TestFiles.registry
        assertEquals(12, r.size)
        assertEquals((0..11).toList(), r.all.map { it.id })
        assertEquals("motorbike", r[1]!!.name)
        assertEquals(1.5, r[1]!!.riskWeight)
        assertEquals("Xe máy", r[1]!!.labelVi)
        assertEquals(setOf("pothole", "stairs_down", "curb"), r.all.filter { it.stepMemory }.map { it.name }.toSet())
        assertTrue(!r[9]!!.alertable) // crosswalk: audio_clip NONE
    }

    @Test
    fun `doc duoc dang mot dong trong tai lieu phan chia nhiem vu`() {
        val yaml = """
            version: "1.0"
            classes:
              0:  { name: "person", label_vi: "Người", tier: 1, risk_weight: 1.0, audio_clip: "STOP", ground_contact: true }
              5:  { name: "pothole", label_vi: "Ổ gà", tier: 3, risk_weight: 1.4, audio_clip: "STOP", ground_contact: true, step_memory: true }
        """.trimIndent()
        val r = ClassRegistry.fromYaml(yaml)
        assertEquals(2, r.size)
        assertEquals(1.4, r[5]!!.riskWeight)
        assertTrue(r[5]!!.stepMemory)
        assertEquals("Người", r[0]!!.labelVi)
    }

    @Test
    fun `lop la van coi la vat can`() {
        val info = TestFiles.registry.infoOrDefault(42)
        assertTrue(info.alertable && info.groundContact)
    }

    @Test
    fun `HazardAlert toJson khop file vi du trong contracts`() {
        val a = HazardAlert(
            alertId = 15, timestampNs = 583920131000000, frameId = 1024, level = AlertLevel.CRITICAL,
            hazardType = HazardType.H1_STATIC_OBSTACLE, direction = Direction.CENTER, audioClip = AudioClip.STOP,
            hapticPattern = HapticPattern.CRITICAL, ttcS = 2.1, distanceM = 2.31, sourceTrackId = 7,
        )
        assertEquals(MiniJson.parse(TestFiles.read("contracts/examples/hazard_alert.example.json")), MiniJson.parse(a.toJson()))
    }

    @Test
    fun `HazardAlert FAIL_SAFE khop vi du va bat buoc fault_reason`() {
        val a = HazardAlert(
            16, 583920900000000, null, AlertLevel.FAIL_SAFE, HazardType.SYSTEM_FAULT, Direction.NONE,
            AudioClip.NONE, HapticPattern.FAIL_SAFE, faultReason = "STALE",
        )
        assertEquals(MiniJson.parse(TestFiles.read("contracts/examples/hazard_alert.failsafe.example.json")), MiniJson.parse(a.toJson()))
        assertFailsWith<IllegalArgumentException> {
            HazardAlert(1, 0, null, AlertLevel.FAIL_SAFE, HazardType.SYSTEM_FAULT, Direction.NONE, AudioClip.STOP, HapticPattern.FAIL_SAFE)
        }
    }

    @Test
    fun `SpatialObject toJson khop file vi du trong contracts`() {
        val o = SpatialObject(
            frameId = 1024, trackId = 7, classId = 1, className = "motorbike", confidence = 0.87f,
            bbox = BBox(0.41f, 0.52f, 0.66f, 0.88f),
            depth = DepthInfo(2.35, 2.31, DepthSource.DEPTH_ANYTHING_V2), bearingDeg = 4.0,
            motion = Motion(0.535, 0.01, 2.31, -1.1, 2.1),
        )
        val expected = MiniJson.parse(TestFiles.read("contracts/examples/spatial_object.example.json")) as Map<*, *>
        val actual = MiniJson.parse(o.toJson()) as Map<*, *>
        assertEquals(expected.keys, actual.keys)
        // Float 0.87f/0.41f... khi đổi sang Double lệch ở chữ số thứ 8 -> so sánh có sai số
        fun close(a: Any?, b: Any?) {
            when (a) {
                is Map<*, *> -> a.keys.forEach { close(a[it], (b as Map<*, *>)[it]) }
                is Double -> assertEquals(a, b as Double, 1e-4)
                else -> assertEquals(a, b)
            }
        }
        close(expected, actual)
    }
}
