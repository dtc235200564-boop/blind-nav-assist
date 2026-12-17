package vn.blindnav.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

class ByteTrackTest {
    private fun det(cls: Int, conf: Float, x: Float, y: Float, w: Float = 0.2f, h: Float = 0.3f) =
        RawDetection(cls, conf, x, y, x + w, y + h)

    @Test
    fun `track moi chi xuat ra sau du minHits khung`() {
        val bt = ByteTrack()
        assertTrue(bt.update(listOf(det(1, 0.9f, 0.4f, 0.4f))).isEmpty())
        val out = bt.update(listOf(det(1, 0.9f, 0.41f, 0.4f)))
        assertEquals(1, out.size)
        assertEquals(2, out[0].hits)
    }

    @Test
    fun `giu nguyen trackId khi vat di chuyen`() {
        val bt = ByteTrack()
        var id = -1
        for (k in 0 until 20) {
            val out = bt.update(listOf(det(0, 0.85f, 0.2f + k * 0.01f, 0.3f + k * 0.005f)))
            if (k >= 1) {
                assertEquals(1, out.size)
                if (id == -1) id = out[0].trackId else assertEquals(id, out[0].trackId)
            }
        }
    }

    @Test
    fun `mat dau 3 khung roi thay lai van giu trackId`() {
        val bt = ByteTrack()
        bt.update(listOf(det(1, 0.9f, 0.30f, 0.4f)))
        val id = bt.update(listOf(det(1, 0.9f, 0.32f, 0.4f))).single().trackId
        repeat(3) { assertTrue(bt.update(emptyList()).isEmpty()) }
        // Vật đã đi tiếp theo vận tốc cũ (~0.02/khung) trong lúc bị che
        val back = bt.update(listOf(det(1, 0.9f, 0.40f, 0.4f)))
        assertEquals(id, back.single().trackId)
    }

    @Test
    fun `khung do tin cay thap van giu duoc track cu`() {
        val bt = ByteTrack()
        bt.update(listOf(det(0, 0.9f, 0.5f, 0.5f)))
        val id = bt.update(listOf(det(0, 0.9f, 0.5f, 0.5f))).single().trackId
        // Bị che một phần -> độ tin cậy tụt còn 0.3 (dưới highThresh)
        val out = bt.update(listOf(det(0, 0.3f, 0.5f, 0.5f)))
        assertEquals(id, out.single().trackId)
    }

    @Test
    fun `khung do tin cay thap khong mo track moi`() {
        val bt = ByteTrack()
        repeat(5) { assertTrue(bt.update(listOf(det(0, 0.35f, 0.5f, 0.5f))).isEmpty()) }
        assertEquals(0, bt.activeCount)
    }

    @Test
    fun `hai vat rieng biet co hai trackId khac nhau`() {
        val bt = ByteTrack()
        val a = det(0, 0.9f, 0.05f, 0.4f)
        val b = det(0, 0.9f, 0.70f, 0.4f)
        bt.update(listOf(a, b))
        val out = bt.update(listOf(a, b))
        assertEquals(2, out.size)
        assertNotEquals(out[0].trackId, out[1].trackId)
    }

    @Test
    fun `khac class thi khong ghep voi nhau`() {
        val bt = ByteTrack()
        bt.update(listOf(det(0, 0.9f, 0.4f, 0.4f)))
        val personId = bt.update(listOf(det(0, 0.9f, 0.4f, 0.4f))).single().trackId
        // Cùng chỗ nhưng là xe máy -> track khác
        bt.update(listOf(det(1, 0.9f, 0.4f, 0.4f)))
        val out = bt.update(listOf(det(1, 0.9f, 0.4f, 0.4f)))
        assertNotEquals(personId, out.single().trackId)
    }

    @Test
    fun `mat dau qua maxLostFrames thi xoa track`() {
        val bt = ByteTrack(ByteTrackConfig(maxLostFrames = 5))
        bt.update(listOf(det(2, 0.9f, 0.4f, 0.4f)))
        val id = bt.update(listOf(det(2, 0.9f, 0.4f, 0.4f))).single().trackId
        repeat(5) { bt.update(emptyList()) }
        assertEquals(1, bt.activeCount)
        bt.update(emptyList())
        assertEquals(0, bt.activeCount)
        assertEquals(listOf(id), bt.removedIds)
    }
}
