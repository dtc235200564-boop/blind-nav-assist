package vn.blindnav.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * So khớp với bộ mẫu chuẩn của TV2 (fusion_test_vectors.json), sai số cho phép 1e-3 m.
 * Ưu tiên file thật trong ai_pipeline/; nếu nhánh hiện tại chưa có thì dùng bản sao trong src/test/resources/.
 * Intrinsics và hệ số affine lấy từ chính file mẫu, nên vẫn đúng khi TV2 cập nhật số đo thật.
 */
@Suppress("UNCHECKED_CAST")
class FusionVectorsTest {
    private val text: String = TestFiles.repoFile("ai_pipeline/depth/data/fusion_test_vectors.json")?.readText(Charsets.UTF_8)
        ?: TestFiles.read("core_engine/src/test/resources/fusion_test_vectors.json")
    private val root = MiniJson.parse(text) as Map<String, Any?>
    private val calib = CalibrationConfig.fromJson(text)
    private val vectors = root["vectors"] as List<Map<String, Any?>>
    private val tol = 1e-3

    private fun Map<String, Any?>.num(key: String): Double = this[key] as Double

    @Test
    fun `SpatialFusion khop d_horiz cua TV2`() {
        assertTrue(vectors.isNotEmpty())
        for (v in vectors) {
            val expected = v["expected"] as Map<String, Any?>
            val x = v.num("x_norm")
            val y = v.num("y_norm")
            val map = DepthMap(FloatArray(96 * 128) { v.num("d_raw").toFloat() }, 96, 128)
            val box = BBox((x - 0.05).toFloat(), (y - 0.05).toFloat(), (x + 0.05).toFloat(), (y + 0.05).toFloat())
            val r = SpatialFusion(calib).measure(
                box, map, Environment.valueOf(v["env"] as String), v.num("pitch_deg"), v.num("h_cam_m"), groundContact = false,
            )
            assertNotNull(r, "${v["id"]}")
            assertEquals(expected.num("z_c_m"), r.dRawM, tol, "${v["id"]} z_c")
            assertEquals(expected.num("d_horiz_m"), r.dHorizM, tol, "${v["id"]} d_horiz")
        }
    }

    @Test
    fun `CameraGeometry khop toa do va Ground-Plane cua TV2`() {
        for (v in vectors) {
            val expected = v["expected"] as Map<String, Any?>
            val zC = calib.affineFor(Environment.valueOf(v["env"] as String)).apply(v.num("d_raw"))
            val p = CameraGeometry.pointFromDepth(v.num("x_norm"), v.num("y_norm"), zC, calib.intrinsics, v.num("pitch_deg"))
            assertEquals(expected.num("forward_m"), p.forward, tol, "${v["id"]} forward")
            assertEquals(expected.num("lateral_m"), p.lateral, tol, "${v["id"]} lateral")
            assertEquals(expected.num("down_m"), p.down, tol, "${v["id"]} down")

            val ground = CameraGeometry.groundPoint(v.num("x_norm"), v.num("y_norm"), v.num("h_cam_m"), calib.intrinsics, v.num("pitch_deg"))
            val expectedGround = expected["ground_plane_d_horiz_m"] as Double?
            if (expectedGround == null) {
                assertEquals(null, ground, "${v["id"]} không được cắt mặt đất")
            } else {
                assertNotNull(ground, "${v["id"]}")
                assertEquals(expectedGround, ground.horiz, tol, "${v["id"]} ground")
            }
        }
    }
}
