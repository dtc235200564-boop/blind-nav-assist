package vn.blindnav.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class RiskScorerTest {
    private val reg = TestFiles.registry
    private val ms = 1_000_000L

    private fun obj(track: Int, cls: Int, d: Double, bearing: Double = 0.0, ttc: Double? = null, uDot: Double = 0.0, frame: Long = 1) =
        SpatialObject(
            frameId = frame, trackId = track, classId = cls, className = reg.infoOrDefault(cls).name, confidence = 0.9f,
            bbox = BBox(0.4f, 0.4f, 0.6f, 0.8f), depth = DepthInfo(d, d, DepthSource.DEPTH_ANYTHING_V2),
            bearingDeg = bearing, motion = Motion(0.5, uDot, d, if (ttc != null) -d / ttc else 0.0, ttc),
        )

    private fun freeSpace(left: Boolean = true, right: Boolean = true, frame: Long = 1, dropoff: Double? = null, head: Double? = null, unlabeled: Double? = null) =
        FreeSpaceState(
            frame, 0,
            listOf(
                ZoneState(Zone.LEFT, left, if (left) null else 1.0, null),
                ZoneState(Zone.CENTER, dropoff == null && unlabeled == null, unlabeled, dropoff),
                ZoneState(Zone.RIGHT, right, if (right) null else 1.0, null),
            ),
            head?.let { DepthHazard(Zone.CENTER, it) },
            listOfNotNull(unlabeled?.let { DepthHazard(Zone.CENTER, it) }),
        )

    @Test
    fun `proximity trong hanh lang bao CRITICAL ngay khung dau`() {
        val c = RiskScorer(reg).evaluate(listOf(obj(1, 3, 1.0)), null, emptyList(), 1)
        assertEquals(AlertLevel.CRITICAL, c.single().level)
        assertEquals(AudioClip.STOP, c.single().audio)
        assertEquals(HazardType.H1_STATIC_OBSTACLE, c.single().type)
    }

    @Test
    fun `vat gan nhung o ngoai hanh lang thi khong bao`() {
        // 1.0 m nhưng lệch 60° -> ngang 0.87 m, ngoài hành lang 0.6 m
        assertTrue(RiskScorer(reg).evaluate(listOf(obj(1, 3, 1.0, bearing = 60.0)), null, emptyList(), 1).isEmpty())
    }

    @Test
    fun `TTC phai du 3 khung lien tiep moi bao`() {
        val rs = RiskScorer(reg)
        assertTrue(rs.evaluate(listOf(obj(1, 0, 4.0, ttc = 2.2)), null, emptyList(), 1).isEmpty())
        assertTrue(rs.evaluate(listOf(obj(1, 0, 3.9, ttc = 2.1)), null, emptyList(), 2).isEmpty())
        val c = rs.evaluate(listOf(obj(1, 0, 3.8, ttc = 2.0)), null, emptyList(), 3).single()
        assertEquals(AlertLevel.HIGH, c.level)
        assertEquals(2.0, c.ttcS)
    }

    @Test
    fun `TTC rat ngan thi nang len CRITICAL`() {
        val rs = RiskScorer(reg)
        repeat(2) { rs.evaluate(listOf(obj(1, 1, 2.0, ttc = 1.2)), null, emptyList(), it.toLong()) }
        assertEquals(AlertLevel.CRITICAL, rs.evaluate(listOf(obj(1, 1, 2.0, ttc = 1.2)), null, emptyList(), 3).single().level)
    }

    @Test
    fun `xe may cat ngang la H4`() {
        val rs = RiskScorer(reg)
        // Xe đang ở bên phải (lệch ~1.5 m) nhưng dịch sang trái nhanh: sẽ cắt hành lang khi tới nơi
        repeat(3) { rs.evaluate(listOf(obj(4, 1, 3.0, bearing = 30.0, ttc = 2.0, uDot = -0.5)), null, emptyList(), it.toLong()) }
        val c = rs.evaluate(listOf(obj(4, 1, 3.0, bearing = 30.0, ttc = 2.0, uDot = -0.5)), null, emptyList(), 4)
        assertEquals(HazardType.H4_MOVING_CROSSING, c.single().type)
    }

    @Test
    fun `vach qua duong khong bao gio canh bao`() {
        assertTrue(RiskScorer(reg).evaluate(listOf(obj(1, 9, 0.8)), null, emptyList(), 1).isEmpty())
    }

    @Test
    fun `5 vat cung luc xep vat nguy hiem nhat len dau`() {
        val objs = listOf(
            obj(1, 10, 1.1), // ghế, weight 0.8
            obj(2, 0, 1.0), // người, 1.0
            obj(3, 2, 1.15), // ô tô, 1.6 -> nguy hiểm nhất dù xa hơn một chút
            obj(4, 11, 0.9), // bàn, 0.8
            obj(5, 3, 1.2), // cột điện, 1.2
        )
        val c = RiskScorer(reg).evaluate(objs, null, emptyList(), 1)
        assertEquals(5, c.size)
        assertEquals(3, c.first().trackId)
    }

    @Test
    fun `HIGH vat can tinh thi chi huong ne ve ben trong`() {
        val rs = RiskScorer(reg)
        val o = obj(1, 4, 2.4, bearing = -5.0, ttc = 2.2) // rào chắn lệch trái một chút
        repeat(2) { rs.evaluate(listOf(o), freeSpace(), emptyList(), it.toLong()) }
        assertEquals(AudioClip.RIGHT, rs.evaluate(listOf(o), freeSpace(), emptyList(), 3).single().audio)

        val rs2 = RiskScorer(reg)
        repeat(2) { rs2.evaluate(listOf(o), freeSpace(right = false), emptyList(), it.toLong()) }
        assertEquals(AudioClip.LEFT, rs2.evaluate(listOf(o), freeSpace(right = false), emptyList(), 3).single().audio)

        val rs3 = RiskScorer(reg)
        repeat(2) { rs3.evaluate(listOf(o), freeSpace(false, false), emptyList(), it.toLong()) }
        assertEquals(AudioClip.STOP, rs3.evaluate(listOf(o), freeSpace(false, false), emptyList(), 3).single().audio)
    }

    @Test
    fun `hut chan gan bao CRITICAL ngay, xa hon can 2 lan Depth`() {
        assertEquals(AlertLevel.CRITICAL, RiskScorer(reg).evaluate(emptyList(), freeSpace(dropoff = 1.0), emptyList(), 1).single().level)

        val rs = RiskScorer(reg)
        assertTrue(rs.evaluate(emptyList(), freeSpace(dropoff = 2.0, frame = 1), emptyList(), 1).isEmpty())
        val c = rs.evaluate(emptyList(), freeSpace(dropoff = 2.0, frame = 2), emptyList(), 2).single()
        assertEquals(HazardType.H2_DROP_OFF, c.type)
        assertEquals(AlertLevel.HIGH, c.level)
        assertEquals(AudioClip.STOP, c.audio)
    }

    @Test
    fun `vat ngang dau va vat la khong nhan`() {
        val rs = RiskScorer(reg)
        rs.evaluate(emptyList(), freeSpace(head = 2.5, frame = 1), emptyList(), 1)
        assertEquals(HazardType.H3_HEAD_LEVEL, rs.evaluate(emptyList(), freeSpace(head = 2.5, frame = 2), emptyList(), 2).single().type)
        val unl = RiskScorer(reg).evaluate(emptyList(), freeSpace(unlabeled = 1.0), emptyList(), 1).single()
        assertEquals(AlertLevel.CRITICAL, unl.level)
        assertEquals(HazardType.H1_STATIC_OBSTACLE, unl.type)
    }

    @Test
    fun `nhac StepMemory la H2`() {
        val c = RiskScorer(reg).evaluate(emptyList(), null, listOf(StepReminder(9, 7, 0.6, 0)), 1).single()
        assertEquals(HazardType.H2_DROP_OFF, c.type)
        assertEquals(0.6, c.distanceM)
        assertNotNull(c.trackId)
    }

    @Test
    fun `vat chua co khoang cach thi chua cham diem`() {
        val o = obj(1, 0, 1.0).copy(depth = null, motion = null)
        assertNull(RiskScorer(reg).evaluate(listOf(o), null, emptyList(), 1).firstOrNull())
    }
}
