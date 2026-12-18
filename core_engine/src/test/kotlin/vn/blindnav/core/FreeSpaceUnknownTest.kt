package vn.blindnav.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Depth hỏng (0/NaN) ở một hành lang phải là UNKNOWN, không được coi là trống. */
class FreeSpaceUnknownTest {
    private val scene = SyntheticScene()

    private fun analyze(map: DepthMap, s: SyntheticScene = scene) =
        FreeSpaceAnalyzer(s.calib).analyze(map, s.env, s.pitchDeg, s.hCamM)

    /** Thay giá trị các điểm thỏa [where] (tọa độ chuẩn hóa 0..1) bằng [value]. */
    private fun broken(s: SyntheticScene, value: Float, where: (Double, Double) -> Boolean): DepthMap {
        val m = s.render()
        for (y in 0 until m.height) for (x in 0 until m.width) {
            if (where((x + 0.5) / m.width, (y + 0.5) / m.height)) m.values[y * m.width + x] = value
        }
        return m
    }

    @Test
    fun `mat dat phang day du Depth thi van la FREE`() {
        assertTrue(analyze(scene.render()).zones.all { it.status == ZoneStatus.FREE })
    }

    @Test
    fun `nua phai toan 0 hoac NaN thi ben phai UNKNOWN, ben trai van FREE`() {
        for (bad in listOf(0f, Float.NaN, -1f, Float.POSITIVE_INFINITY)) {
            val s = analyze(broken(scene, bad) { x, _ -> x > 0.55 })
            assertEquals(ZoneStatus.UNKNOWN, s.zone(Zone.RIGHT).status, "bad=$bad")
            assertEquals(ZoneStatus.FREE, s.zone(Zone.LEFT).status, "bad=$bad")
            assertEquals(Zone.LEFT, s.bestSide(), "bad=$bad")
        }
    }

    @Test
    fun `chi mat phan mat dat thi cung UNKNOWN vi khong biet co hut chan`() {
        val s = analyze(broken(scene, 0f) { x, y -> x > 0.55 && y > 0.6 })
        assertEquals(ZoneStatus.UNKNOWN, s.zone(Zone.RIGHT).status)
    }

    @Test
    fun `chi mat phan tren thi cung UNKNOWN vi khong biet co vat can`() {
        val s = analyze(broken(scene, 0f) { x, y -> x > 0.55 && y < 0.6 })
        assertEquals(ZoneStatus.UNKNOWN, s.zone(Zone.RIGHT).status)
    }

    @Test
    fun `vai diem hong le te khong lam mat trang thai FREE`() {
        val m = scene.render()
        for (i in m.values.indices step 10) m.values[i] = 0f
        assertTrue(analyze(m).zones.all { it.status == ZoneStatus.FREE })
    }

    @Test
    fun `da thay vat can thi la BLOCKED du Depth thieu`() {
        val s = SyntheticScene().apply { boxes += SyntheticScene.Box(1.5, 0.4, 1.2, 0.0, 1.0) }
        val z = analyze(broken(s, 0f) { x, y -> x > 0.55 && y > 0.8 }, s).zone(Zone.RIGHT)
        assertEquals(ZoneStatus.BLOCKED, z.status)
    }

    @Test
    fun `Depth hong hoan toan giong trang thai unknown`() {
        val s = analyze(DepthMap(FloatArray(120 * 160), 120, 160))
        assertTrue(s.zones.all { it.status == ZoneStatus.UNKNOWN })
        assertTrue(FreeSpaceState.unknown().zones.all { it.status == ZoneStatus.UNKNOWN })
    }

    @Test
    fun `RiskScorer khong chi huong ne sang ben UNKNOWN`() {
        // Vật chính giữa: bình thường ưu tiên né PHẢI. Bên phải hỏng Depth -> phải chỉ TRÁI.
        fun audio(map: DepthMap): AudioClip {
            val scorer = RiskScorer(TestFiles.registry)
            val obj = SpatialObject(
                frameId = 1, trackId = 1, classId = 3, className = "electric_pole", confidence = 0.9f,
                bbox = BBox(0.4f, 0.2f, 0.6f, 0.8f), depth = DepthInfo(2.2, 2.2, DepthSource.YOLO26N_DEPTH),
                bearingDeg = 0.0, motion = Motion(0.5, 0.0, 2.2, -1.0, 2.2),
            )
            val fs = analyze(map)
            return (1..3).map { scorer.evaluate(listOf(obj), fs, emptyList(), it.toLong()) }.last()
                .first { it.key == "track:1" }.audio
        }
        assertEquals(AudioClip.RIGHT, audio(scene.render()))
        assertEquals(AudioClip.LEFT, audio(broken(scene, 0f) { x, _ -> x > 0.55 }))
        assertEquals(AudioClip.STOP, audio(broken(scene, 0f) { x, _ -> x > 0.55 || x < 0.45 }))
    }
}
