package vn.blindnav.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class FreeSpaceAnalyzerTest {
    private fun analyze(scene: SyntheticScene, boxes: List<BBox> = emptyList()) =
        FreeSpaceAnalyzer(scene.calib).analyze(scene.render(), scene.env, scene.pitchDeg, scene.hCamM, boxes)

    @Test
    fun `mat duong phang thi ca 3 hanh lang deu trong`() {
        val s = analyze(SyntheticScene())
        assertTrue(s.zones.all { it.free }, s.zones.toString())
        assertNull(s.headHazard)
        assertTrue(s.unlabeled.isEmpty())
    }

    @Test
    fun `vat chan chinh giua thi giua bi chan, hai ben con trong`() {
        val scene = SyntheticScene().apply { boxes += SyntheticScene.Box(1.5, -0.3, 0.3, 0.0, 1.0) }
        val s = analyze(scene)
        val c = s.zone(Zone.CENTER)
        assertTrue(!c.free)
        assertEquals(1.5, c.nearestObstacleM!!, 0.1)
        assertTrue(s.zone(Zone.LEFT).free && s.zone(Zone.RIGHT).free)
    }

    @Test
    fun `vat chan ben trai thi chi con ben phai trong`() {
        val scene = SyntheticScene().apply {
            boxes += SyntheticScene.Box(1.5, -1.2, 0.3, 0.0, 1.0)
        }
        val s = analyze(scene)
        assertTrue(!s.zone(Zone.LEFT).free && !s.zone(Zone.CENTER).free)
        assertEquals(Zone.RIGHT, s.bestSide())
    }

    @Test
    fun `bac xuong phia truoc la hut chan H2`() {
        val scene = SyntheticScene().apply {
            dropEdgeForwardM = 1.8
            dropM = 0.6
        }
        val c = analyze(scene).zone(Zone.CENTER)
        assertNotNull(c.nearestDropoffM)
        assertEquals(1.8, c.nearestDropoffM!!, 0.3)
        assertTrue(!c.free)
    }

    @Test
    fun `bac thap hon nguong dropoff thi khong bao`() {
        val scene = SyntheticScene().apply {
            dropEdgeForwardM = 1.8
            dropM = 0.2 // < 0.40 m
        }
        assertNull(analyze(scene).zone(Zone.CENTER).nearestDropoffM)
    }

    @Test
    fun `bien hieu ngang dau ma ben duoi trong la H3`() {
        val scene = SyntheticScene().apply { boxes += SyntheticScene.Box(2.0, -0.5, 0.5, 1.5, 1.9) }
        val s = analyze(scene)
        assertNotNull(s.headHazard)
        assertEquals(2.0, s.headHazard!!.distanceM, 0.2)
    }

    @Test
    fun `nguoi dung chan tu dat len thi khong tinh la H3`() {
        val scene = SyntheticScene().apply { boxes += SyntheticScene.Box(2.0, -0.3, 0.3, 0.0, 1.8) }
        val s = analyze(scene)
        assertNull(s.headHazard)
        assertTrue(!s.zone(Zone.CENTER).free)
    }

    @Test
    fun `vat chan khong co khung YOLO la vat la khong nhan`() {
        val box = SyntheticScene.Box(1.6, -0.3, 0.3, 0.0, 0.8)
        val scene = SyntheticScene().apply { boxes += box }
        val noLabel = analyze(scene)
        assertEquals(listOf(Zone.CENTER), noLabel.unlabeled.map { it.zone })
        assertEquals(1.6, noLabel.unlabeled.single().distanceM, 0.1)
        val labeled = analyze(scene, listOf(scene.bboxOf(box)))
        assertTrue(labeled.unlabeled.isEmpty(), labeled.unlabeled.toString())
    }
}
