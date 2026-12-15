package vn.blindnav.core

import kotlin.math.hypot
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class SpatialFusionTest {
    private val intr = CalibrationConfig.SAMPLE.intrinsics

    @Test
    fun `cong thuc bu pitch dung nhu tai lieu Pipeline`() {
        // Điểm ở tâm ảnh: X_c = Y_c = 0 -> Z_horiz = Z_c·cos(pitch)
        val p = CameraGeometry.pointFromDepth(0.5, 0.5, 2.0, intr, 10.0)
        assertEquals(2.0 * Math.cos(Math.toRadians(10.0)), p.horiz, 1e-9)
        // Điểm lệch: kiểm theo công thức Z_horiz = Z_c·cos − Y_c·sin, d = sqrt(X² + Z_horiz²)
        val zc = 3.0
        val q = CameraGeometry.pointFromDepth(0.75, 0.25, zc, intr, 10.0)
        val xc = (0.75 * 480 - 240.0) / 560.2 * zc
        val yc = (0.25 * 640 - 320.0) / 560.2 * zc
        val th = Math.toRadians(10.0)
        assertEquals(hypot(xc, zc * Math.cos(th) - yc * Math.sin(th)), q.horiz, 1e-9)
    }

    @Test
    fun `d_min_ground hop ly voi camera deo nguc`() {
        // h_cam 1.26 m, pitch 10°, nửa góc nhìn dọc ~29.7° -> mép dưới nhìn đất ở ~1.5 m
        val d = CameraGeometry.dMinGround(1.26, intr, 10.0)
        assertNotNull(d)
        assertTrue(d in 1.3..1.7, "d_min_ground = $d")
    }

    @Test
    fun `vat cach 2 m chinh dien do ra dung 2 m va khop Ground-Plane`() {
        val scene = SyntheticScene()
        val box = SyntheticScene.Box(2.0, -0.3, 0.3, 0.0, 1.0)
        scene.boxes += box
        val r = SpatialFusion(scene.calib).measure(scene.bboxOf(box), scene.render(), Environment.OUTDOOR, 10.0, 1.26, groundContact = true)
        assertNotNull(r)
        assertEquals(2.0, r.dHorizM, 0.05)
        assertEquals(0.0, r.bearingDeg, 2.0)
        assertEquals(true, r.groundCheckAgrees)
        assertEquals(2.0, r.dGroundM!!, 0.1)
        assertEquals(r.dHorizM, r.dFusedM, 1e-12)
    }

    @Test
    fun `vat ben phai co bearing duong`() {
        val scene = SyntheticScene()
        val box = SyntheticScene.Box(2.5, 0.5, 1.0, 0.0, 1.2)
        scene.boxes += box
        val r = SpatialFusion(scene.calib).measure(scene.bboxOf(box), scene.render(), Environment.OUTDOOR, 10.0, 1.26, true)!!
        assertTrue(r.bearingDeg > 10.0, "bearing = ${r.bearingDeg}")
        assertEquals(hypot(2.5, 0.75), r.dHorizM, 0.1)
    }

    @Test
    fun `dung he so affine theo moi truong trong nha ngoai troi`() {
        val raw = DepthMap(FloatArray(10 * 10) { 2.0f }, 10, 10)
        val f = SpatialFusion(CalibrationConfig.SAMPLE)
        val box = BBox(0.4f, 0.4f, 0.6f, 0.6f)
        val indoor = f.measure(box, raw, Environment.INDOOR, 0.0, 1.26, false)!!
        val outdoor = f.measure(box, raw, Environment.OUTDOOR, 0.0, 1.26, false)!!
        assertEquals(1.04 * 2.0 - 0.08, indoor.dRawM, 1e-9)
        assertEquals(1.12 * 2.0 - 0.15, outdoor.dRawM, 1e-9)
    }

    @Test
    fun `phan vi 25 nghieng ve phan gan cua vat`() {
        // Nửa vùng là 1 m, nửa là 5 m -> phân vị 25 phải ra 1 m (lấy phía gần, an toàn)
        val w = 20
        val vals = FloatArray(w * w) { i -> if ((i % w) < w / 2) 1f else 5f }
        val calib = CalibrationConfig.SAMPLE.copy(affineOutdoor = AffineParams(1.0, 0.0))
        val r = SpatialFusion(calib).measure(BBox(0f, 0f, 1f, 1f), DepthMap(vals, w, w), Environment.OUTDOOR, 0.0, 1.26, false)!!
        assertEquals(1.0, r.dRawM, 1e-9)
    }

    @Test
    fun `hai cach do lech nhieu thi lay gia tri nho hon`() {
        // Depth báo 4 m nhưng chân vật ở mép dưới ứng với ~2 m trên mặt đất
        val calib = CalibrationConfig.SAMPLE.copy(affineOutdoor = AffineParams(1.0, 0.0))
        val map = DepthMap(FloatArray(40 * 40) { 4f }, 40, 40)
        val box = BBox(0.4f, 0.55f, 0.6f, 0.85f)
        val r = SpatialFusion(calib).measure(box, map, Environment.OUTDOOR, 10.0, 1.26, true)!!
        assertEquals(false, r.groundCheckAgrees)
        assertEquals(r.dGroundM!!, r.dFusedM, 1e-12)
        assertTrue(r.dFusedM < r.dHorizM)
    }

    @Test
    fun `vat khong cham dat thi khong kiem cheo Ground-Plane`() {
        val map = DepthMap(FloatArray(40 * 40) { 2f }, 40, 40)
        val r = SpatialFusion(CalibrationConfig.SAMPLE).measure(BBox(0.4f, 0.1f, 0.6f, 0.3f), map, Environment.OUTDOOR, 10.0, 1.26, false)!!
        assertNull(r.groundCheckAgrees)
        assertNull(r.dGroundM)
    }

    @Test
    fun `vung loi toan diem khong hop le thi tra null`() {
        val map = DepthMap(FloatArray(20 * 20) { Float.NaN }, 20, 20)
        assertNull(SpatialFusion(CalibrationConfig.SAMPLE).measure(BBox(0.2f, 0.2f, 0.8f, 0.8f), map, Environment.OUTDOOR, 10.0, 1.26, true))
    }

    @Test
    fun `doc device_calibration json theo mau tai lieu`() {
        val json = """
            {
              "device_model": "OnePlus Ace 3V",
              "depth_model": { "source": "YOLO26N_DEPTH", "file_name": "yolo26n_depth_384.tflite", "input_width": 384 },
              "intrinsics": { "width": 480, "height": 640, "fx": 560.2, "fy": 560.2, "cx": 240.0, "cy": 320.0 },
              "affine": { "INDOOR": { "a": 1.04, "b": -0.08 }, "OUTDOOR": { "a": 1.12, "b": -0.15 } },
              "roi_inner_ratio": 0.50, "roi_percentile": 25,
              "head_zone_max_y_norm": 0.33, "head_hazard_threshold_m": 3.0, "dropoff_delta_z_m": 0.40
            }
        """.trimIndent()
        val c = CalibrationConfig.fromJson(json)
        assertEquals(CalibrationConfig.SAMPLE, c)
        assertEquals(DepthSource.YOLO26N_DEPTH, c.depthSource)
    }

    @Test
    fun `doc device_calibration json dang a_in b_in`() {
        val json = """{"intrinsics":{"width":480,"height":640,"fx":500,"fy":500,"cx":240,"cy":320},
            "a_in":1.0,"b_in":0.1,"a_out":1.2,"b_out":-0.2}"""
        val c = CalibrationConfig.fromJson(json)
        assertEquals(AffineParams(1.0, 0.1), c.affineIndoor)
        assertEquals(AffineParams(1.2, -0.2), c.affineOutdoor)
        assertFalse(runCatching { CalibrationConfig.fromJson("""{"affine":{}}""") }.isSuccess)
    }
}
